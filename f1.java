# Smart Library Management System
# Flask + SQLite + JWT Authentication
# Mini Project - BCS501

from flask import Flask, request, jsonify
from flask_sqlalchemy import SQLAlchemy
from flask_bcrypt import Bcrypt
from flask_jwt_extended import JWTManager, create_access_token, jwt_required, get_jwt_identity
from datetime import datetime, timedelta

app = Flask(__name__)
app.config['SQLALCHEMY_DATABASE_URI'] = 'sqlite:///library.db'
app.config['JWT_SECRET_KEY'] = 'supersecretkey'
db = SQLAlchemy(app)
bcrypt = Bcrypt(app)
jwt = JWTManager(app)

# ==========================
# Database Models
# ==========================
class User(db.Model):
    id = db.Column(db.Integer, primary_key=True)
    name = db.Column(db.String(120), nullable=False)
    email = db.Column(db.String(120), unique=True, nullable=False)
    password = db.Column(db.String(120), nullable=False)
    role = db.Column(db.String(20), default='member')  # admin, librarian, member

class Book(db.Model):
    id = db.Column(db.Integer, primary_key=True)
    title = db.Column(db.String(150), nullable=False)
    author = db.Column(db.String(120))
    category = db.Column(db.String(80))
    isbn = db.Column(db.String(50), unique=True)
    publisher = db.Column(db.String(120))
    year = db.Column(db.Integer)
    copies_total = db.Column(db.Integer, default=1)
    copies_available = db.Column(db.Integer, default=1)

class Transaction(db.Model):
    id = db.Column(db.Integer, primary_key=True)
    user_id = db.Column(db.Integer, db.ForeignKey('user.id'))
    book_id = db.Column(db.Integer, db.ForeignKey('book.id'))
    issue_date = db.Column(db.DateTime, default=datetime.utcnow)
    due_date = db.Column(db.DateTime)
    return_date = db.Column(db.DateTime, nullable=True)
    fine = db.Column(db.Float, default=0.0)
    status = db.Column(db.String(20), default='issued')  # issued, returned, overdue

# ==========================
# Helper Functions
# ==========================
def calc_fine(due_date, return_date):
    if return_date > due_date:
        days_late = (return_date - due_date).days
        return days_late * 5.0  # ₹5 per day fine
    return 0.0

# ==========================
# Routes
# ==========================

@app.route('/')
def home():
    return jsonify(message="Welcome to Smart Library Management System (BCS501)")

# -------- User Registration --------
@app.route('/register', methods=['POST'])
def register():
    data = request.json
    hashed_pw = bcrypt.generate_password_hash(data['password']).decode('utf-8')
    user = User(name=data['name'], email=data['email'], password=hashed_pw, role=data.get('role', 'member'))
    db.session.add(user)
    db.session.commit()
    return jsonify(message="User registered successfully"), 201

# -------- User Login --------
@app.route('/login', methods=['POST'])
def login():
    data = request.json
    user = User.query.filter_by(email=data['email']).first()
    if user and bcrypt.check_password_hash(user.password, data['password']):
        token = create_access_token(identity={'id': user.id, 'role': user.role}, expires_delta=timedelta(hours=2))
        return jsonify(token=token, role=user.role)
    return jsonify(message="Invalid credentials"), 401

# -------- Add Book (Admin/Librarian) --------
@app.route('/books', methods=['POST'])
@jwt_required()
def add_book():
    user = get_jwt_identity()
    if user['role'] not in ['admin', 'librarian']:
        return jsonify(message="Access denied"), 403

    data = request.json
    new_book = Book(**data)
    db.session.add(new_book)
    db.session.commit()
    return jsonify(message="Book added successfully")

# -------- View All Books --------
@app.route('/books', methods=['GET'])
@jwt_required()
def view_books():
    books = Book.query.all()
    return jsonify([
        {'id': b.id, 'title': b.title, 'author': b.author, 'category': b.category,
         'available': b.copies_available, 'isbn': b.isbn}
        for b in books
    ])

# -------- Update Book --------
@app.route('/books/<int:book_id>', methods=['PUT'])
@jwt_required()
def update_book(book_id):
    user = get_jwt_identity()
    if user['role'] not in ['admin', 'librarian']:
        return jsonify(message="Access denied"), 403

    book = Book.query.get(book_id)
    if not book:
        return jsonify(message="Book not found"), 404

    data = request.json
    for key, value in data.items():
        setattr(book, key, value)
    db.session.commit()
    return jsonify(message="Book updated successfully")

# -------- Delete Book --------
@app.route('/books/<int:book_id>', methods=['DELETE'])
@jwt_required()
def delete_book(book_id):
    user = get_jwt_identity()
    if user['role'] != 'admin':
        return jsonify(message="Only admin can delete books"), 403
    book = Book.query.get(book_id)
    if not book:
        return jsonify(message="Book not found"), 404
    db.session.delete(book)
    db.session.commit()
    return jsonify(message="Book deleted successfully")

# -------- Issue Book --------
@app.route('/issue', methods=['POST'])
@jwt_required()
def issue_book():
    user = get_jwt_identity()
    if user['role'] not in ['admin', 'librarian']:
        return jsonify(message="Access denied"), 403

    data = request.json
    book = Book.query.get(data['book_id'])
    member = User.query.get(data['user_id'])

    if not book or not member:
        return jsonify(message="Invalid user or book"), 404
    if book.copies_available <= 0:
        return jsonify(message="No copies available"), 400

    due_date = datetime.utcnow() + timedelta(days=14)
    transaction = Transaction(book_id=book.id, user_id=member.id, due_date=due_date)
    book.copies_available -= 1
    db.session.add(transaction)
    db.session.commit()
    return jsonify(message=f"Book issued to {member.name} till {due_date.date()}")

# -------- Return Book --------
@app.route('/return/<int:transaction_id>', methods=['POST'])
@jwt_required()
def return_book(transaction_id):
    user = get_jwt_identity()
    if user['role'] not in ['admin', 'librarian']:
        return jsonify(message="Access denied"), 403

    trans = Transaction.query.get(transaction_id)
    if not trans or trans.status != 'issued':
        return jsonify(message="Transaction not found or already returned"), 404

    trans.return_date = datetime.utcnow()
    trans.fine = calc_fine(trans.due_date, trans.return_date)
    trans.status = 'returned'

    book = Book.query.get(trans.book_id)
    book.copies_available += 1
    db.session.commit()
    return jsonify(message=f"Book returned. Fine: ₹{trans.fine}")

# -------- Reports (Issued / Returned / Overdue) --------
@app.route('/reports', methods=['GET'])
@jwt_required()
def reports():
    transactions = Transaction.query.all()
    data = []
    for t in transactions:
        data.append({
            'id': t.id,
            'book_id': t.book_id,
            'user_id': t.user_id,
            'issue_date': t.issue_date.date(),
            'due_date': t.due_date.date(),
            'return_date': t.return_date.date() if t.return_date else None,
            'fine': t.fine,
            'status': t.status
        })
    return jsonify(data)

# -------- Search Books --------
@app.route('/search', methods=['GET'])
def search_books():
    query = request.args.get('q', '')
    books = Book.query.filter(Book.title.ilike(f'%{query}%')).all()
    return jsonify([{'id': b.id, 'title': b.title, 'author': b.author, 'available': b.copies_available} for b in books])

# ==========================
# Initialize Database
# ==========================
@app.before_first_request
def create_tables():
    db.create_all()

# ==========================
# Run Server
# ==========================
if __name__ == '__main__':
    app.run(debug=True)
